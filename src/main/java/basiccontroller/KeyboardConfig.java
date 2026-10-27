package basiccontroller;

import java.awt.*;
import java.awt.event.*;
import javax.swing.*;
import plugin.ControllerPlugin.Buttons;

/** Capture before Swing traversal/accelerators, with an isolated staged-input preview. */
public final class KeyboardConfig extends JDialog {
    private static final String[] NAMES={"Stick Up","Stick Down","Stick Left","Stick Right","L","R","D-Pad Up","D-Pad Down","D-Pad Left","D-Pad Right","C Up","C Down","C Left","C Right","Start","A","B","Z"};
    private int[] keys=KeyboardSettings.current.keys();
    private final JButton[] bindings=new JButton[keys.length];
    private int waiting=-1,swallow;
    private final JSlider strength=new JSlider(20,127,KeyboardSettings.current.strength());
    private final JCheckBox circular=new JCheckBox("Limit Diagonal Stick Range to a Circle"),invertX=new JCheckBox("Invert Horizontal Stick"),invertY=new JCheckBox("Invert Vertical Stick"),
        slow=new JCheckBox("Enable Precision Modifier"),sides=new JCheckBox("Capture Left / Right and Numpad Keys Separately"),duplicates=new JCheckBox("Allow One Key to Control Multiple Buttons");
    private final JComboBox<String> opposites=new JComboBox<>(new String[]{"Neutral (Opposites Cancel)","Most Recently Pressed Wins"});
    private final JSpinner slowStrength=new JSpinner(new SpinnerNumberModel(40,1,127,1));
    private int slowKey=KeyboardSettings.current.slowKey();
    private final JButton slowBinding=new JButton(),preview=new JButton("Click here, then hold keys to test input");
    private final JLabel status=new JLabel("Changes are staged until Apply or OK"),output=new JLabel("X: 0   Y: 0   Buttons: None");
    private final BasicKeyboardPlugin testPad=new BasicKeyboardPlugin();
    private final KeyEventDispatcher capture=this::capture;
    private final Timer timer;
    private final Runnable release;

    public KeyboardConfig(JFrame parent,Runnable release){
        super(parent,"KernelN64 Keyboard Controller",true);this.release=release;release.run();
        JPanel content=new JPanel(new BorderLayout(10,10));content.setBorder(BorderFactory.createEmptyBorder(12,12,12,12));
        JPanel hints=new JPanel(new GridLayout(0,1));hints.add(new JLabel("Click a binding, then press a key. Escape cancels capture."));
        hints.add(new JLabel("Backspace clears a binding. Assigned keys take priority in the game view."));content.add(hints,BorderLayout.NORTH);
        JPanel basic=new JPanel(new BorderLayout(8,8)),grid=new JPanel(new GridLayout(9,4,8,6));
        for(int i=0;i<keys.length;i++){
            int index=i;grid.add(new JLabel(NAMES[i]));bindings[i]=new JButton();bindings[i].setFocusTraversalKeysEnabled(false);
            bindings[i].addActionListener(e->{waiting=index;status.setText("Press a key for "+NAMES[index]);refresh();bindings[index].requestFocusInWindow();});grid.add(bindings[i]);
        }
        basic.add(grid,BorderLayout.CENTER);JPanel analog=new JPanel(new BorderLayout());analog.add(new JLabel("Stick Strength (80 Is the Default):"),BorderLayout.NORTH);
        strength.setMajorTickSpacing(20);strength.setPaintTicks(true);strength.setPaintLabels(true);analog.add(strength);basic.add(analog,BorderLayout.SOUTH);
        JPanel advanced=new JPanel();advanced.setLayout(new BoxLayout(advanced,BoxLayout.Y_AXIS));
        advanced.add(circular);advanced.add(invertX);advanced.add(invertY);advanced.add(new JLabel("Opposite Stick Directions:"));advanced.add(opposites);
        advanced.add(slow);JPanel precision=new JPanel(new FlowLayout(FlowLayout.LEFT));precision.add(new JLabel("Modifier:"));precision.add(slowBinding);precision.add(new JLabel("Strength:"));precision.add(slowStrength);advanced.add(precision);
        slowBinding.setFocusTraversalKeysEnabled(false);slowBinding.addActionListener(e->{waiting=keys.length;refresh();slowBinding.requestFocusInWindow();});
        advanced.add(sides);advanced.add(duplicates);advanced.add(new JLabel("Side capture affects new assignments; existing bindings remain unchanged."));
        advanced.add(Box.createVerticalStrut(12));advanced.add(preview);advanced.add(output);advanced.add(new JLabel("Staged input stays here; Escape leaves the test area."));
        preview.setFocusTraversalKeysEnabled(false);preview.addFocusListener(new FocusAdapter(){public void focusLost(FocusEvent e){testPad.releaseAll();}});
        JTabbedPane tabs=new JTabbedPane();tabs.addTab("Basic",basic);tabs.addTab("Advanced",advanced);content.add(tabs);
        JPanel bottom=new JPanel(new BorderLayout());bottom.add(status,BorderLayout.NORTH);JPanel buttons=new JPanel(new FlowLayout(FlowLayout.RIGHT));
        JButton defaults=new JButton("Defaults"),apply=new JButton("Apply"),ok=new JButton("OK"),cancel=new JButton("Cancel");
        defaults.addActionListener(e->stage(KeyboardSettings.defaults()));apply.addActionListener(e->apply(false));ok.addActionListener(e->apply(true));cancel.addActionListener(e->dispose());
        buttons.add(defaults);buttons.add(cancel);buttons.add(apply);buttons.add(ok);bottom.add(buttons);content.add(bottom,BorderLayout.SOUTH);setContentPane(content);
        stage(KeyboardSettings.current);
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(capture);
        timer=new Timer(50,e->{Buttons value=new Buttons();testPad.readMapping(mapping(),value);StringBuilder names=new StringBuilder();
            String[] labels={"A","B","Z","Start","D-Up","D-Down","D-Left","D-Right","L","R","C-up","C-down","C-left","C-right"};
            int[] masks={Buttons.A_BUTTON,Buttons.B_BUTTON,Buttons.Z_TRIG,Buttons.START_BUTTON,Buttons.U_DPAD,Buttons.D_DPAD,Buttons.L_DPAD,Buttons.R_DPAD,Buttons.L_TRIG,Buttons.R_TRIG,Buttons.U_CBUTTON,Buttons.D_CBUTTON,Buttons.L_CBUTTON,Buttons.R_CBUTTON};
            for(int i=0;i<masks.length;i++)if((value.value&masks[i])!=0){if(names.length()>0)names.append(" ");names.append(labels[i]);}
            output.setText("X: "+value.getXAxis()+"   Y: "+value.getYAxis()+"   Buttons: "+(names.length()==0?"None":names));});timer.start();
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);pack();setMinimumSize(new Dimension(600,getHeight()));setLocationRelativeTo(parent);
    }
    private KeyboardSettings.Mapping mapping(){return new KeyboardSettings.Mapping(keys,strength.getValue(),circular.isSelected(),invertX.isSelected(),invertY.isSelected(),slow.isSelected(),slowKey,(Integer)slowStrength.getValue(),opposites.getSelectedIndex()==1,sides.isSelected(),duplicates.isSelected());}
    private void stage(KeyboardSettings.Mapping m){keys=m.keys();strength.setValue(m.strength());circular.setSelected(m.circular());invertX.setSelected(m.invertX());invertY.setSelected(m.invertY());slow.setSelected(m.slowEnabled());slowKey=m.slowKey();slowStrength.setValue(m.slowStrength());opposites.setSelectedIndex(m.lastWins()?1:0);sides.setSelected(m.distinguishSides());duplicates.setSelected(m.allowDuplicates());waiting=-1;testPad.releaseAll();refresh();status.setText("Changes are staged until Apply or OK");}
    private void apply(boolean close){
        if(waiting>=0){status.setText("Finish key capture or press Escape before applying");return;}
        try{KeyboardSettings.save(mapping());release.run();testPad.releaseAll();status.setText("Applied live; release held keys, then press again");if(close)dispose();}
        catch(java.io.IOException e){JOptionPane.showMessageDialog(this,e.getMessage(),"Save Controls",JOptionPane.ERROR_MESSAGE);}
    }
    private boolean capture(KeyEvent event){
        Component source=event.getComponent();if(source==null||SwingUtilities.getWindowAncestor(source)!=this)return false;
        int code=event.getKeyCode();
        if(swallow!=0&&code==swallow){if(event.getID()==KeyEvent.KEY_RELEASED)swallow=0;event.consume();return true;}
        if(waiting>=0){
            if(event.getID()==KeyEvent.KEY_PRESSED){
                swallow=code;
                if(code==KeyEvent.VK_ESCAPE){waiting=-1;status.setText("Capture cancelled");}
                else if(code!=KeyEvent.VK_UNDEFINED){
                    int binding=code==KeyEvent.VK_BACK_SPACE?0:KeyboardSettings.binding(code,sides.isSelected()?captureLocation(event):0);
                    int conflict=-1;
                    if(!duplicates.isSelected()&&binding!=0)for(int i=0;i<keys.length;i++)if(i!=waiting&&KeyboardSettings.overlaps(keys[i],binding)){conflict=i;break;}
                    if(conflict>=0)status.setText(KeyboardSettings.keyName(binding)+" is assigned to "+NAMES[conflict]+"; clear it first or allow shared keys");
                    else{if(waiting==keys.length)slowKey=binding;else keys[waiting]=binding;waiting=-1;status.setText("Binding staged; Apply to use it live");}
                }
                refresh();
            }
            event.consume();return true;
        }
        if(preview.isFocusOwner()){
            if(code==KeyEvent.VK_ESCAPE){testPad.releaseAll();opposites.requestFocusInWindow();event.consume();return true;}
            if(event.getID()==KeyEvent.KEY_PRESSED)testPad.wmKeyDown(code,event.getKeyLocation());
            else if(event.getID()==KeyEvent.KEY_RELEASED)testPad.wmKeyUp(code,event.getKeyLocation());
            event.consume();return true;
        }
        return false;
    }
    private static int captureLocation(KeyEvent event){int location=event.getKeyLocation();return location==KeyEvent.KEY_LOCATION_STANDARD?0:location;}
    private void refresh(){for(int i=0;i<keys.length;i++)bindings[i].setText(waiting==i?"Press a key...":KeyboardSettings.keyName(keys[i]));slowBinding.setText(waiting==keys.length?"Press a key...":KeyboardSettings.keyName(slowKey));}
    @Override public void dispose(){KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(capture);if(timer!=null)timer.stop();testPad.releaseAll();release.run();super.dispose();}
}
